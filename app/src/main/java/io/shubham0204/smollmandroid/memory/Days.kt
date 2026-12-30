package io.shubham0204.smollmandroid.memory

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.WeekFields

/** Dates as the store keeps them: ISO day strings, and week/month keys that sort as text. */
object Days {

    private val ISO: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

    fun iso(d: LocalDate): String = d.format(ISO)

    fun parse(s: String): LocalDate? = runCatching { LocalDate.parse(s, ISO) }.getOrNull()

    fun todayKey(ts: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String =
        iso(java.time.Instant.ofEpochMilli(ts).atZone(zone).toLocalDate())

    /** 2026-12-30 -> 2026-W53 (ISO week). */
    fun weekKey(d: LocalDate): String {
        val wf = WeekFields.ISO
        val week = d.get(wf.weekOfWeekBasedYear())
        val year = d.get(wf.weekBasedYear())
        return String.format("%04d-W%02d", year, week)
    }

    fun monthKey(d: LocalDate): String = String.format("%04d-%02d", d.year, d.monthValue)

    fun keyFor(d: LocalDate, level: String): String =
        when (level) {
            "day" -> iso(d)
            "week" -> weekKey(d)
            "month" -> monthKey(d)
            else -> iso(d)
        }

    /** Start (inclusive) and end (exclusive) of a period key. */
    fun range(level: String, period: String): Pair<LocalDate, LocalDate>? =
        when (level) {
            "day" -> parse(period)?.let { it to it.plusDays(1) }
            "week" -> {
                val m = Regex("(\\d{4})-W(\\d{2})").matchEntire(period)
                if (m == null) null else {
                    val year = m.groupValues[1].toInt()
                    val week = m.groupValues[2].toInt()
                    val wf = WeekFields.ISO
                    val monday =
                        LocalDate.of(year, 1, 4).with(wf.weekBasedYear(), year.toLong()).with(wf.weekOfWeekBasedYear(), week.toLong())
                            .with(DayOfWeek.MONDAY)
                    monday to monday.plusWeeks(1)
                }
            }
            "month" -> {
                val m = Regex("(\\d{4})-(\\d{2})").matchEntire(period)
                if (m == null) null else {
                    val y = m.groupValues[1].toInt()
                    val mo = m.groupValues[2].toInt()
                    val first = LocalDate.of(y, mo, 1)
                    first to first.plusMonths(1)
                }
            }
            else -> null
        }

    /** «امبارح»، «النهاردة»، «الأسبوع اللي فات» -> a period, not just a date. */
    data class Asked(val level: String, val period: String, val label: String)

    fun periodAsked(raw: String, today: LocalDate): Asked? {
        val n = " " + Text.normalise(raw) + " "
        fun has(vararg w: String) = w.any { n.contains(" $it ") || n.contains(" $it،") }

        if (has("الاسبوع اللي فات", "الاسبوع الماضي", "اسبوع اللي فات", "الاسبوع اللي عدى")) {
            return Asked("week", weekKey(today.minusWeeks(1)), "الأسبوع اللي فات")
        }
        if (has("الاسبوع ده", "الاسبوع الحالي", "الاسبوع دا")) return Asked("week", weekKey(today), "الأسبوع ده")
        if (has("الشهر اللي فات", "الشهر الماضي", "شهر اللي فات")) {
            return Asked("month", monthKey(today.minusMonths(1)), "الشهر اللي فات")
        }
        if (has("الشهر ده", "الشهر الحالي", "الشهر دا")) return Asked("month", monthKey(today), "الشهر ده")
        if (has("امبارح", "امبارحه", "البارحه", "امس")) return Asked("day", iso(today.minusDays(1)), "امبارح")
        if (has("النهارده", "النهاردة", "اليوم")) return Asked("day", iso(today), "النهاردة")
        if (has("اول امبارح", "أول امبارح")) return Asked("day", iso(today.minusDays(2)), "أول امبارح")
        if (has("بكره", "بكرة", "غدا")) return Asked("day", iso(today.plusDays(1)), "بكرة")
        return null
    }

    /** A day written inside a sentence: ٢٠٢٦-١٢-٣٠، ٣٠/١٢، امبارح. */
    fun dayIn(raw: String, today: LocalDate): String? {
        val n = Text.normalise(raw)
        Regex("(\\d{4})-(\\d{1,2})-(\\d{1,2})").find(n)?.let { m ->
            runCatching {
                return iso(LocalDate.of(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt()))
            }
        }
        Regex("(?<!\\d)(\\d{1,2})/(\\d{1,2})(?:/(\\d{2,4}))?").find(n)?.let { m ->
            val d = m.groupValues[1].toIntOrNull() ?: return@let
            val mo = m.groupValues[2].toIntOrNull() ?: return@let
            val y = m.groupValues[3].toIntOrNull()?.let { if (it < 100) 2000 + it else it } ?: today.year
            runCatching { return iso(LocalDate.of(y, mo, d)) }
        }
        return periodAsked(raw, today)?.let { a -> if (a.level == "day") a.period else null }
    }
}
