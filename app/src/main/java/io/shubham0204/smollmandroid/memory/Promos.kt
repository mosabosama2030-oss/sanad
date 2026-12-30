package io.shubham0204.smollmandroid.memory

import java.time.LocalDate
import java.time.ZoneId

/**
 * Promos: a target, a counter, a value and an expiry, per platform.
 *
 * What he gains if he finishes and what he loses if the shift ends first are computed from those
 * four numbers every time they are shown. Nothing about «مكسب ضايع» is stored, because a stored
 * figure goes stale on the next completed trip.
 */
object Promos {

    data class Standing(
        val key: String,
        val platform: String,
        val title: String,
        val done: Int,
        val target: Int,
        val remaining: Int,
        val valueText: String,
        val status: String,
        val expiresOn: String,
        val gainIfFinished: String,
        val atRisk: Boolean,
    )

    fun standing(b: Bonus, today: LocalDate, now: Long = 0L): Standing {
        val done = b.progressCount.coerceAtMost(if (b.targetCount > 0) b.targetCount else b.progressCount)
        val remaining = (b.targetCount - done).coerceAtLeast(0)
        val expired =
            (b.expiresAt > 0 && now > 0 && now > b.expiresAt) ||
                (b.expiresOn.isNotEmpty() && (Days.parse(b.expiresOn)?.isBefore(today) ?: false))
        val status =
            when {
                b.targetCount > 0 && done >= b.targetCount -> Bonus.STATUS_ACHIEVED
                expired -> Bonus.STATUS_MISSED
                else -> Bonus.STATUS_IN_PROGRESS
            }
        val gain =
            when {
                b.valueNum != null -> "${Text.arabic(fmt(b.valueNum))} ${b.unit}"
                b.valueMin != null && b.valueMax != null -> "${Text.arabic(fmt(b.valueMin))}–${Text.arabic(fmt(b.valueMax))} ${b.unit}"
                else -> b.valueText
            }
        val atRisk = status == Bonus.STATUS_IN_PROGRESS && remaining > 0 && (
            (b.expiresAt > 0 && b.expiresAt - (now.takeIf { it > 0 } ?: System.currentTimeMillis()) <= DAY_MS) ||
                (b.expiresOn.isNotEmpty() && (Days.parse(b.expiresOn)?.let { java.time.temporal.ChronoUnit.DAYS.between(today, it) <= 1 } ?: false))
            )
        return Standing(b.key, b.platform, b.title, done, b.targetCount, remaining, b.valueText, status, b.expiresOn, gain, atRisk)
    }

    data class Trip(val platform: String = "", val price: Double? = null, val km: Double? = null, val at: Long = 0)
    data class Verdict(val counted: Boolean, val reason: String, val question: String? = null)

    /**
     * A trip offered against a promo. It is counted only when every condition we can read passes,
     * and every trip — counted or skipped — is written down with its reason, so a wrong rule shows.
     * A condition we cannot read is not ignored: the trip is held and he is asked.
     */
    fun countTrip(store: MemoryStore, bonusKey: String, trip: Trip, now: Long, today: LocalDate): Verdict =
        store.transaction { countTripIn(store, bonusKey, trip, now, today) }

    // tx-inherited: countTrip() opens the transaction and calls this
    private fun countTripIn(store: MemoryStore, bonusKey: String, trip: Trip, now: Long, today: LocalDate): Verdict {
        val b = store.bonus(bonusKey) ?: return Verdict(false, "مفيش عرض بالرقم ده")
        // A promo belongs to one account on one platform. A trip from somewhere else never counts
        // towards it, or he would chase a target that is further away than it looks.
        if (b.platform.isNotEmpty() && trip.platform.isNotEmpty() && !b.platform.equals(trip.platform, ignoreCase = true)) {
            store.insertPromoTrip(
                PromoTrip(bonusKey = bonusKey, at = now, counted = false, reason = "منصة تانية (${trip.platform})", platform = trip.platform, price = trip.price, km = trip.km),
            )
            return Verdict(false, "منصة تانية (${trip.platform})")
        }
        fun record(counted: Boolean, reason: String): Verdict {
            store.insertPromoTrip(
                PromoTrip(bonusKey = bonusKey, at = now, counted = counted, reason = reason, platform = trip.platform, price = trip.price, km = trip.km),
            )
            return Verdict(counted, reason)
        }
        if (b.unparsed.isNotEmpty()) {
            store.insertPromoTrip(
                PromoTrip(bonusKey = bonusKey, at = now, counted = false, reason = "شرط مش مفهوم", platform = trip.platform, price = trip.price, km = trip.km),
            )
            return Verdict(false, "شرط مش مفهوم", "شرط العرض «${b.unparsed}» مش قادر أطبقه لوحده — أعدّي المشوار ده على العرض ولا لأ؟")
        }
        for (c in b.conditions) {
            val parts = c.split(':')
            when (parts[0]) {
                "platform" -> if (trip.platform.isNotEmpty() && !trip.platform.equals(parts.getOrNull(1) ?: "", true)) {
                    return record(false, "منصة تانية (${trip.platform})")
                }
                "min_km" -> {
                    val min = parts.getOrNull(1)?.toDoubleOrNull() ?: 0.0
                    val km = trip.km ?: return Verdict(false, "مفيش مسافة أتحقق بيها", "المشوار ده مسافته كام؟")
                    if (km < min) return record(false, "مسافة ${fmt(km)} أقل من شرط ${fmt(min)} كم")
                }
                "min_price" -> {
                    val min = parts.getOrNull(1)?.toDoubleOrNull() ?: 0.0
                    val price = trip.price ?: return Verdict(false, "مفيش سعر أتحقق بيه", "المشوار ده سعره كام؟")
                    if (price < min) return record(false, "سعر ${fmt(price)} أقل من شرط ${fmt(min)}")
                }
                "window" -> {
                    val hour = java.time.Instant.ofEpochMilli(if (trip.at > 0) trip.at else now).atZone(ZoneId.systemDefault()).hour
                    val from = parts.getOrNull(1)?.substringBefore(':')?.toIntOrNull() ?: 0
                    val to = parts.getOrNull(2)?.substringBefore(':')?.toIntOrNull() ?: 24
                    if (hour < from || hour >= to) return record(false, "بره وقت العرض (الساعة ${Text.arabic(hour.toString())})")
                }
            }
        }
        val updated = b.copy(progressCount = b.progressCount + 1, updatedAt = now)
        store.updateBonus(updated)
        // Earned: the money joins the day's total once. The counter above stays on its own account.
        if (updated.targetCount > 0 && updated.progressCount >= updated.targetCount && updated.earnedAt == 0L) {
            val value = updated.valueNum
            if (value != null) {
                store.insertIncome(
                    IncomeEntry(
                        day = Days.iso(today),
                        source = updated.platform.ifEmpty { "عرض" },
                        amount = value,
                        unit = updated.unit,
                        bonusKey = updated.key,
                        note = if (updated.account.isEmpty()) "بونص اتكسب" else "بونص اتكسب — ${updated.account}",
                        at = now,
                    ),
                )
                store.updateBonus(updated.copy(earnedAt = now))
            } else {
                store.updateBonus(updated.copy(earnedAt = now))
                return Verdict(true, "اتحسب", "العرض خلص — قيمته كام بالظبط عشان أحطها في إجمالي اليوم؟")
            }
        }
        return record(true, "اتحسب")
    }

    /** Count one more completed trip towards a promo. Deterministic: same input, same counter. */
    fun addTrip(store: MemoryStore, key: String, count: Int = 1, at: Long = System.currentTimeMillis()): Bonus? {
        val b = store.bonus(key) ?: return null
        val updated = b.copy(progressCount = b.progressCount + count, updatedAt = at)
        store.updateBonus(updated)
        return updated
    }

    /** The one line the app shows him: where he stands, what he gains, what he loses. */
    fun line(b: Bonus, today: LocalDate, now: Long = 0L): String {
        val s = standing(b, today, now)
        return when (s.status) {
            Bonus.STATUS_ACHIEVED -> "${s.platform}: خلصته — ${s.gainIfFinished} في جيبك."
            Bonus.STATUS_MISSED -> "${s.platform}: فات — كان ${s.gainIfFinished} وضاع."
            else -> {
                val tail = if (s.atRisk) " والعرض بينتهي قريب، باقي ${Text.arabic(s.remaining.toString())} بس." else ""
                val unit = if (b.unitLabel.isEmpty()) "" else " " + b.unitLabel
                val who = if (b.account.isEmpty()) s.platform.ifEmpty { "العرض" } else "${s.platform} — ${b.account}"
                "$who: ${Text.arabic(s.done.toString())} من ${Text.arabic(s.target.toString())}$unit — باقي ${Text.arabic(s.remaining.toString())}، ومكسبهم ${s.gainIfFinished}.$tail"
            }
        }
    }

    /** The day's income: every earned bonus from every account and platform, added up. */
    fun dayTotal(store: MemoryStore, day: String): Double = store.incomesOfDay(day).sumOf { it.amount }

    fun defaults(): List<Bonus> =
        listOf(
            Bonus(
                key = "uber.100_10",
                platform = "Uber",
                title = "١٠٠ جنيه لكل ١٠ مشاوير",
                targetCount = 10,
                valueNum = 100.0,
                valueText = "100 لكل 10 مشاوير",
                unit = "EGP",
            ),
            Bonus(
                key = "didi.per_trip",
                platform = "DiDi",
                title = "بونص على كل رحلة",
                targetCount = 0,
                valueMin = 8.0,
                valueMax = 16.0,
                valueText = "بين 8 و 16",
                unit = "EGP",
            ),
        )

    const val DAY_MS = 24L * 60 * 60 * 1000

    private fun fmt(v: Double): String = if (v == Math.floor(v) && !v.isInfinite()) v.toLong().toString() else v.toString()
}

/**
 * A bonus that changes by the hour.
 *
 * The value of a trip depends on which band it falls in, so the advisor cannot value the bonus until
 * it knows the hour. When the band boundary falls inside the trip, the honest answer is to say so
 * rather than pick one.
 */
object BonusBands {

    data class Band(val fromHour: Int, val toHour: Int, val value: String)

    fun parse(b: Bonus): List<Band> =
        b.bands.mapNotNull { token ->
            val m = Regex("(\\d{1,2}):\\d{2}-(\\d{1,2}):\\d{2}=(\\S+)").matchEntire(token) ?: return@mapNotNull null
            Band(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3])
        }

    fun valueAt(b: Bonus, hour: Int): String? = parse(b).firstOrNull { hour >= it.fromHour && hour < it.toHour }?.value

    /** 6:55 to 7:10 with a boundary at 7 is two bands, and pretending otherwise is a guess. */
    fun crossesBoundary(b: Bonus, startHour: Int, endHour: Int): Boolean {
        if (endHour <= startHour) return false
        return parse(b).any { it.fromHour in (startHour + 1)..endHour }
    }

    fun describe(b: Bonus): String {
        val bands = parse(b)
        if (bands.isEmpty()) return ""
        return "البونص بالشرايح: " + bands.joinToString("، ") { "${it.fromHour}:00–${it.toHour}:00 = ${it.value}" }
    }
}
