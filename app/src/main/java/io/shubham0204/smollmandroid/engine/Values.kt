package io.shubham0204.smollmandroid.engine

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Values and computations. Pure arithmetic and parsing: no fact is ever invented, and a missing
 * value is asked for rather than assumed.
 */
object Values {

    private val WORD_NUM: Map<String, Number> =
        mapOf(
            "صفر" to 0, "واحد" to 1, "واحده" to 1, "اتنين" to 2, "اثنين" to 2,
            "تلاته" to 3, "ثلاثه" to 3, "اربعه" to 4, "خمسه" to 5, "سته" to 6,
            "سبعه" to 7, "تمانيه" to 8, "تمانية" to 8, "تمان" to 8, "تسعه" to 9,
            "عشره" to 10, "عشرة" to 10, "حداشر" to 11, "اتناشر" to 12, "عشرين" to 20,
            "تلاتين" to 30, "ثلاثين" to 30, "اربعين" to 40, "خمسين" to 50, "ستين" to 60,
            "سبعين" to 70, "تمانين" to 80, "تسعين" to 90, "ميه" to 100, "مية" to 100,
            "مئه" to 100, "الف" to 1000, "نص" to 0.5, "ربع" to 0.25,
        )

    private val NUM_RE = Regex("\\d+(?:[.,]\\d+)?")
    private val PERIOD_AM = setOf("الصبح", "صباحا", "الفجر", "الصباح")
    private val PERIOD_PM = setOf("العصر", "الظهر", "بعد", "الليل", "بالليل", "مساء", "المساء", "المغرب")

    fun parseNumber(text: String): Double? {
        val norm = ArabicText.normalise(text)
        NUM_RE.find(norm)?.let { return it.value.replace(",", ".").toDoubleOrNull() }
        for (t in ArabicText.tokens(norm)) WORD_NUM[t]?.let { return it.toDouble() }
        return null
    }

    /** Minutes from midnight. Understands «2 العصر», «8 الصبح» and «14:00». */
    fun parseTime(text: String): Int? {
        val norm = ArabicText.normalise(text)
        val toks = ArabicText.tokens(norm)
        Regex("\\b(\\d{1,2})\\s*[:.]\\s*(\\d{2})\\b").find(norm)?.let { m ->
            val h = m.groupValues[1].toInt()
            val mi = m.groupValues[2].toInt()
            if (h in 0..23 && mi in 0..59) return h * 60 + mi
        }
        var hour: Int? = null
        for (t in toks) {
            if (NUM_RE.matches(t)) {
                val v = t.toIntOrNull() ?: continue
                if (v in 0..24) {
                    hour = v
                    break
                }
            }
            WORD_NUM[t]?.let {
                val asInt = it.toInt()
                if (asInt >= 0 && asInt <= 24) {
                    hour = asInt
                    return@let
                }
            }
            if (hour != null) break
        }
        val h0 = hour ?: return null
        var h = h0
        val pm = toks.any { it in PERIOD_PM }
        val am = toks.any { it in PERIOD_AM }
        if (h == 12 && am) h = 0 else if (pm && h < 12) h += 12
        return if (h in 0..24) (h % 24) * 60 else null
    }

    fun fmtTime(minutes: Int): String {
        val m = ((minutes % (24 * 60)) + 24 * 60) % (24 * 60)
        val h = m / 60
        val mm = m % 60
        val suffix = if (h >= 18 || h < 4) "بالليل" else if (h < 12) "الصبح" else "بعد الظهر"
        val h12 = if (h % 12 == 0) 12 else h % 12
        return if (mm != 0) "$h12:${mm.toString().padStart(2, '0')} $suffix" else "$h12 $suffix"
    }

    fun fmtNum(value: Double): String =
        if (abs(value - value.roundToLong().toDouble()) < 1e-9) value.roundToLong().toString()
        else String.format("%.2f", value).trimEnd('0').trimEnd('.')

    private val SAFE = Regex("^[\\d\\s+\\-*/().]+$")

    fun evaluate(expr: String): Double? {
        var s = expr
        s = s.replace("×", "*").replace("x", "*").replace("÷", "/")
        s = s.replace("زائد", "+").replace("ناقص", "-")
        s = s.replace("٪", "/100*").replace("%", "/100*")
        s = s.replace(Regex("[^\\d\\s+\\-*/().]"), "")
        s = s.trim()
        if (s.isEmpty() || !SAFE.matches(s)) return null
        return try {
            ExpressionParser(s).parse()
        } catch (e: Exception) {
            null
        }
    }

    fun parseDate(text: String): LocalDate? {
        val t = text.map { if (it in '٠'..'٩') ('0' + (it - '٠')) else it }.joinToString("")
        Regex("(\\d{4})[-/](\\d{1,2})[-/](\\d{1,2})").find(t)?.let {
            return runCatching { LocalDate.of(it.groupValues[1].toInt(), it.groupValues[2].toInt(), it.groupValues[3].toInt()) }.getOrNull()
        }
        Regex("(\\d{1,2})[-/](\\d{1,2})[-/](\\d{4})").find(t)?.let {
            return runCatching { LocalDate.of(it.groupValues[3].toInt(), it.groupValues[2].toInt(), it.groupValues[1].toInt()) }.getOrNull()
        }
        return null
    }

    fun compute(
        kind: String,
        slots: Map<String, Double>,
        now: LocalDateTime,
        facts: Map<String, Double> = emptyMap(),
    ): Map<String, String> {
        val out = HashMap<String, String>()
        fun n(name: String): Double = slots[name] ?: 0.0
        when (kind) {
            "shift_end" -> {
                val end = (n("start") + n("hours") * 60).toInt() % (24 * 60)
                out["end"] = fmtTime(end)
                out["start"] = fmtTime(n("start").toInt())
                out["hours"] = fmtNum(n("hours"))
            }
            "hours_between" -> {
                val diff = ((n("end") - n("start")) % (24 * 60) + 24 * 60) % (24 * 60)
                out["hours"] = fmtNum(diff / 60.0)
                out["start"] = fmtTime(n("start").toInt())
                out["end"] = fmtTime(n("end").toInt())
            }
            "pay_hours_rate" -> out["total"] = fmtNum(n("hours") * n("rate"))
            "overtime" -> out["total"] = fmtNum(n("hours") * n("rate") * n("multiplier"))
            "monthly" -> out["total"] = fmtNum(n("days") * n("hours") * n("rate"))
            "rate_from_total" -> if (n("hours") != 0.0) out["result"] = fmtNum(n("total") / n("hours"))
            "percent" -> {
                val base = slots["amount"] ?: slots["sales"]
                if (base != null) out["result"] = fmtNum(base * n("percent") / 100.0)
            }
            "split" -> if (n("people") != 0.0) out["result"] = fmtNum(n("total") / n("people"))
            // The date kinds need no facts, so they are answered from the clock alone. The money
            // kinds that read the fact store come after the reader exists, not before.
            "date_tomorrow" -> {
                val d = now.toLocalDate().plusDays(1)
                out["date"] = d.toString()
                out["weekday"] = weekdayName(d)
            }
            "date_after_tomorrow" -> {
                val d = now.toLocalDate().plusDays(2)
                out["date"] = d.toString()
                out["weekday"] = weekdayName(d)
            }
            "date_after_days" -> {
                val days = n("days").toInt()
                val d = now.toLocalDate().plusDays(days.toLong())
                out["days"] = fmtNum(n("days"))
                out["date"] = d.toString()
                out["weekday"] = weekdayName(d)
            }
            "days_left_in_month" -> {
                val d = now.toLocalDate()
                out["left"] = fmtNum((d.lengthOfMonth() - d.dayOfMonth).toDouble())
                out["last_day"] = d.withDayOfMonth(d.lengthOfMonth()).toString()
            }
            "last_day_of_month" -> {
                val d = now.toLocalDate().withDayOfMonth(now.toLocalDate().lengthOfMonth())
                out["last_day"] = d.toString()
                out["weekday"] = weekdayName(d)
            }
            "next_month" -> {
                val d = now.toLocalDate().plusMonths(1).withDayOfMonth(1)
                out["month"] = monthName(d.monthValue)
                out["first_day"] = d.toString()
                out["weekday"] = weekdayName(d)
            }
            "month_name" -> out["month"] = monthName(now.monthValue)
            "price_per_km" -> {
                out["price"] = fmtNum(n("price"))
                out["km"] = fmtNum(n("km"))
                out["per_km"] = if (n("km") != 0.0) fmtNum(n("price") / n("km")) else fmtNum(0.0)
            }
            // Everything below reads named numbers out of the fact store. When a fact is missing the
            // key is simply not written, the template keeps its placeholder, and the engine turns
            // that into a clarification: a missing fact is a question, never a default of zero.
            "left_to_target" -> {
                val target = facts["work.target_net_per_shift"]
                if (target != null) {
                    val earned = n("earned")
                    out["target"] = fmtNum(target)
                    out["left"] = fmtNum(if (earned >= target) 0.0 else target - earned)
                }
            }
            "time_left_in_shift" -> {
                val hours = facts["work.shift_hours"]
                if (hours != null) {
                    val start = n("start")
                    val end = (start + hours * 60).toInt() % (24 * 60)
                    val left = (((end - (now.hour * 60 + now.minute)) % (24 * 60)) + 24 * 60) % (24 * 60)
                    out["start"] = fmtTime(start.toInt())
                    out["hours"] = fmtNum(hours)
                    out["end"] = fmtTime(end)
                    out["left"] = wordsMinutes(left)
                }
            }
            "required_per_hour" -> {
                val gross = facts["work.gross_per_shift"]
                val hours = facts["work.shift_hours"]
                if (gross != null && hours != null && hours != 0.0) {
                    out["gross"] = fmtNum(gross)
                    out["hours"] = fmtNum(hours)
                    out["per_hour"] = fmtNum(gross / hours)
                }
            }
            "required_per_km" -> {
                val gross = facts["work.gross_per_shift"]
                val km = facts["work.shift_km_allowance"]
                if (gross != null && km != null && km != 0.0) {
                    out["gross"] = fmtNum(gross)
                    out["km"] = fmtNum(km)
                    out["per_km"] = fmtNum(gross / km)
                }
            }
            "gross_needed" -> {
                val target = facts["work.target_net_per_shift"]
                val rent = facts["work.car_rent_per_shift"]
                val fuel = facts["work.fuel_per_shift"]
                if (target != null && rent != null && fuel != null) {
                    out["target"] = fmtNum(target)
                    out["rent"] = fmtNum(rent)
                    out["fuel"] = fmtNum(fuel)
                    out["gross"] = fmtNum(target + rent + fuel)
                }
            }
            "shift_plan" -> {
                val gross = facts["work.gross_per_shift"]
                val perHour = facts["work.per_hour"]
                val perKm = facts["work.per_km"]
                val floor = facts["work.min_price_per_km"]
                if (gross != null && perHour != null && perKm != null && floor != null) {
                    out["gross"] = fmtNum(gross)
                    out["per_hour"] = fmtNum(perHour)
                    out["per_km"] = fmtNum(perKm)
                    out["floor"] = fmtNum(floor)
                }
            }
            "day_net" -> {
                val rent = facts["work.car_rent_per_shift"]
                val fuel = facts["work.fuel_per_shift"]
                if (rent != null && fuel != null) {
                    val cost = rent + fuel
                    out["earned"] = fmtNum(n("earned"))
                    out["cost"] = fmtNum(cost)
                    out["net"] = fmtNum(n("earned") - cost)
                }
            }
            "day_vs_target" -> {
                val target = facts["work.target_net_per_shift"]
                val rent = facts["work.car_rent_per_shift"]
                val fuel = facts["work.fuel_per_shift"]
                if (target != null && rent != null && fuel != null) {
                    val net = n("earned") - (rent + fuel)
                    out["net"] = fmtNum(net)
                    out["target"] = fmtNum(target)
                    out["verdict"] =
                        when {
                            net >= target -> "جبت الهدف، تمام كده."
                            net >= 0.8 * target -> "قريب من الهدف، فاضل شوية."
                            else -> "لسه بعيد عن الهدف."
                        }
                }
            }
            "break_even" -> {
                val rent = facts["work.car_rent_per_shift"]
                val fuel = facts["work.fuel_per_shift"]
                val hours = facts["work.shift_hours"]
                if (rent != null && fuel != null && hours != null && hours != 0.0) {
                    val cost = rent + fuel
                    out["cost"] = fmtNum(cost)
                    out["per_hour"] = fmtNum(cost / hours)
                }
            }
            "left_to_cover" -> {
                val rent = facts["work.car_rent_per_shift"]
                val fuel = facts["work.fuel_per_shift"]
                if (rent != null && fuel != null) {
                    val cost = rent + fuel
                    val earned = n("earned")
                    out["cost"] = fmtNum(cost)
                    out["left"] = fmtNum(if (earned >= cost) 0.0 else cost - earned)
                }
            }
            "day_per_hour" -> if (n("hours") != 0.0) out["per_hour"] = fmtNum(n("earned") / n("hours"))
            "day_per_km" -> if (n("km") != 0.0) out["per_km"] = fmtNum(n("earned") / n("km"))
            "day_verdict" -> {
                val target = facts["work.target_net_per_shift"]
                val rent = facts["work.car_rent_per_shift"]
                val fuel = facts["work.fuel_per_shift"]
                val perHourFact = facts["work.per_hour"]
                if (target != null && rent != null && fuel != null && perHourFact != null && n("hours") != 0.0) {
                    val net = n("earned") - (rent + fuel)
                    val perHour = net / n("hours")
                    out["net"] = fmtNum(net)
                    out["per_hour"] = fmtNum(perHour)
                    out["verdict"] =
                        when {
                            perHour >= perHourFact -> "يوم كويس، فوق المطلوب."
                            perHour >= 0.85 * perHourFact -> "يوم مقبول، قريب من المطلوب."
                            else -> "يوم ضعيف، راجع وقت البداية."
                        }
                }
            }
            "trip_verdict" -> {
                val floor = facts["work.min_price_per_km"]
                if (floor != null) {
                    val km = n("km")
                    val price = n("price")
                    out["km"] = fmtNum(km)
                    out["price"] = fmtNum(price)
                    out["floor"] = fmtNum(floor)
                    out["basis"] = "صافي"
                    if (km == 0.0) {
                        out["per_km"] = fmtNum(0.0)
                        out["verdict"] = "المسافة مش واضحة، المشوار كام كيلو؟"
                    } else {
                        val perKm = price / km
                        out["per_km"] = fmtNum(perKm)
                        out["verdict"] =
                            when {
                                perKm >= floor -> "خدها"
                                perKm >= 0.85 * floor -> "على الحد — خدها بس لو الوقت ضيق"
                                else -> "استنى أحسن"
                            }
                    }
                }
            }
            "net_uber" -> {
                // Uber takes nothing per trip: the number it shows him is his. The 100-per-10-trips
                // figure is a bonus that may or may not be earned, so it is not a fee and it never
                // comes off a trip. fee stays 0 until a real per-trip deduction exists.
                out["price"] = fmtNum(n("price"))
                out["fee"] = fmtNum(0.0)
                out["net"] = fmtNum(n("price"))
            }
            "net_didi" -> {
                val rate = facts["work.didi_commission"]
                if (rate != null) {
                    val price = n("price")
                    val cut = price * rate / 100.0
                    val bonus = n("bonus")
                    out["price"] = fmtNum(price)
                    out["rate"] = fmtNum(rate)
                    out["cut"] = fmtNum(cut)
                    // The slot is «bonus», not «fee»: 8..16 EGP per trip is money credited to him,
                    // never a deduction. net = price - commission + bonus. A field named fee holding
                    // a bonus is what produced the sign error; the name moves with the arithmetic.
                    out["bonus"] = fmtNum(bonus)
                    out["net"] = fmtNum(price - cut + bonus)
                }
            }
            "compare_platforms" -> {
                val didiRate = facts["work.didi_commission"]
                if (didiRate != null) {
                    val price = n("price")
                    val uberNet = price
                    val didiNet = price - price * didiRate / 100.0 + n("bonus")
                    out["uber_net"] = fmtNum(uberNet)
                    out["didi_net"] = fmtNum(didiNet)
                    out["better"] = if (uberNet >= didiNet) "أوبر" else "ديدي"
                }
            }
            "fuel_cost" -> {
                val perKm = facts["work.fuel_per_km"]
                if (perKm != null) {
                    out["km"] = fmtNum(n("km"))
                    out["per_km"] = fmtNum(perKm)
                    out["fuel"] = fmtNum(n("km") * perKm)
                }
            }
            "trip_profit" -> {
                val perKm = facts["work.fuel_per_km"]
                if (perKm != null) {
                    val fuel = n("km") * perKm
                    out["price"] = fmtNum(n("price"))
                    out["bonus"] = fmtNum(n("bonus"))
                    out["fuel"] = fmtNum(fuel)
                    out["profit"] = fmtNum(n("price") + n("bonus") - fuel)
                }
            }
            "trips_left" -> {
                val target = facts["work.target_net_per_shift"]
                val avg = n("avg")
                if (target != null && avg != 0.0) {
                    val left = if (n("earned") >= target) 0.0 else target - n("earned")
                    out["left"] = fmtNum(left)
                    out["avg"] = fmtNum(avg)
                    out["trips"] = fmtNum(kotlin.math.ceil(left / avg))
                }
            }
            // The offer and bonus kinds. They are arithmetic over named inputs like everything else:
            // nothing here knows what a ride is, and every number arrives from the fact store.
            "shift_length" -> {
                val hours = facts["work.shift_hours"]
                if (hours != null) out["hours"] = fmtNum(hours)
            }
            "uber_bonus_value" -> {
                val amount = facts["work.uber_bonus_amount"]
                val target = facts["work.uber_bonus_target"]
                if (amount != null && target != null) {
                    out["bonus"] = fmtNum(amount)
                    out["target"] = fmtNum(target)
                }
            }
            "uber_bonus_progress" -> {
                val amount = facts["work.uber_bonus_amount"]
                val target = facts["work.uber_bonus_target"]
                if (amount != null && target != null) {
                    val trips = n("trips")
                    out["trips"] = fmtNum(trips)
                    out["target"] = fmtNum(target)
                    out["left_trips"] = fmtNum(maxOf(0.0, target - trips))
                    out["bonus"] = fmtNum(amount)
                }
            }
            "bonus_lost" -> {
                val amount = facts["work.uber_bonus_amount"]
                val target = facts["work.uber_bonus_target"]
                if (amount != null && target != null) {
                    out["left_trips"] = fmtNum(maxOf(0.0, target - n("trips")))
                    out["bonus"] = fmtNum(amount)
                }
            }
            "bonus_keep_going" -> {
                val amount = facts["work.uber_bonus_amount"]
                val target = facts["work.uber_bonus_target"]
                if (amount != null && target != null) {
                    val leftTrips = maxOf(0.0, target - n("trips"))
                    val tripMinutes = n("trip_minutes")
                    if (tripMinutes != 0.0) {
                        val possible = kotlin.math.floor(n("minutes_left") / tripMinutes)
                        out["left_trips"] = fmtNum(leftTrips)
                        out["trips_possible"] = fmtNum(possible)
                        out["bonus"] = fmtNum(amount)
                        out["verdict"] =
                            when {
                                possible >= leftTrips -> "الوقت يكفي، كمّل"
                                possible >= leftTrips - 1 -> "على الحد، كمّل بس متتأخرش"
                                else -> "الوقت مش كافي، البونص هيتحقق بس لو طلعت بدري"
                            }
                    }
                }
            }
            "didi_bonus_range" -> {
                val low = facts["work.didi_bonus_low"]
                val high = facts["work.didi_bonus_high"]
                if (low != null && high != null) {
                    out["low"] = fmtNum(low)
                    out["high"] = fmtNum(high)
                }
            }
            "didi_bonus_total" -> {
                val low = facts["work.didi_bonus_low"]
                val high = facts["work.didi_bonus_high"]
                if (low != null && high != null) {
                    val trips = n("trips")
                    out["trips"] = fmtNum(trips)
                    out["min_total"] = fmtNum(trips * low)
                    out["max_total"] = fmtNum(trips * high)
                }
            }
            "offer_bonus_gain" -> {
                val amount = facts["work.uber_bonus_amount"]
                val target = facts["work.uber_bonus_target"]
                if (amount != null && target != null && target != 0.0 && n("km") != 0.0) {
                    val price = n("price")
                    val km = n("km")
                    val perKm = price / km
                    val share = amount / target
                    val withBonus = (price + share) / km
                    out["per_km"] = fmtNum(perKm)
                    out["per_km_bonus"] = fmtNum(withBonus)
                    out["delta"] = fmtNum(withBonus - perKm)
                }
            }
            "bonus_all" -> {
                val target = facts["work.uber_bonus_target"]
                val amount = facts["work.uber_bonus_amount"]
                val low = facts["work.didi_bonus_low"]
                val high = facts["work.didi_bonus_high"]
                if (target != null && amount != null && low != null && high != null) {
                    out["trips"] = fmtNum(n("trips"))
                    out["target"] = fmtNum(target)
                    out["bonus"] = fmtNum(amount)
                    out["low"] = fmtNum(low)
                    out["high"] = fmtNum(high)
                }
            }
        }
        return out
    }

    private val MONTHS_AR =
        listOf(
            "يناير", "فبراير", "مارس", "أبريل", "مايو", "يونيو",
            "يوليو", "أغسطس", "سبتمبر", "أكتوبر", "نوفمبر", "ديسمبر",
        )

    /** «٣ ساعات و٢٠ دقيقة» for a count of minutes, so a duration reads like speech. */
    fun wordsMinutes(minutes: Int): String {
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h > 0 && m > 0 -> "${fmtNum(h.toDouble())} ساعات و${fmtNum(m.toDouble())} دقيقة"
            h > 0 -> "${fmtNum(h.toDouble())} ساعات"
            else -> "${fmtNum(m.toDouble())} دقيقة"
        }
    }

    fun monthName(month: Int): String = MONTHS_AR.getOrElse(month - 1) { month.toString() }

    fun weekdayName(date: LocalDate): String =
        when (date.dayOfWeek.value) {
            1 -> "الاتنين"
            2 -> "التلات"
            3 -> "الأربع"
            4 -> "الخميس"
            5 -> "الجمعة"
            6 -> "السبت"
            else -> "الحد"
        }

    fun isoDate(now: LocalDateTime): String = now.format(DateTimeFormatter.ISO_LOCAL_DATE)
}

/** Recursive-descent arithmetic: + - * / and parentheses, nothing else. */
private class ExpressionParser(private val src: String) {
    private var pos = 0

    fun parse(): Double {
        val v = expr()
        skip()
        require(pos == src.length) { "trailing input" }
        return v
    }

    private fun skip() {
        while (pos < src.length && src[pos].isWhitespace()) pos++
    }

    private fun expr(): Double {
        var v = term()
        while (true) {
            skip()
            if (pos < src.length && (src[pos] == '+' || src[pos] == '-')) {
                val op = src[pos++]
                val r = term()
                v = if (op == '+') v + r else v - r
            } else return v
        }
    }

    private fun term(): Double {
        var v = factor()
        while (true) {
            skip()
            if (pos < src.length && (src[pos] == '*' || src[pos] == '/')) {
                val op = src[pos++]
                val r = factor()
                v = if (op == '*') v * r else v / r
            } else return v
        }
    }

    private fun factor(): Double {
        skip()
        if (pos < src.length && src[pos] == '(') {
            pos++
            val v = expr()
            skip()
            require(pos < src.length && src[pos] == ')') { "expected )" }
            pos++
            return v
        }
        val start = pos
        while (pos < src.length && (src[pos].isDigit() || src[pos] == '.')) pos++
        require(pos > start) { "expected number" }
        return src.substring(start, pos).toDouble()
    }
}
