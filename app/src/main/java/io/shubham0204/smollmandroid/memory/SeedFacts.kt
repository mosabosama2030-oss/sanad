package io.shubham0204.smollmandroid.memory

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The seed: the facts he stated before the store existed, kept in the repo as provenance.
 *
 * It is imported once into the store. After that the store is the only place a value is read from;
 * the asset stays as the record of where those values came from, not as a second answer.
 */
@Serializable
data class SeedFact(
    val id: String,
    val subject: String,
    val value: String = "",
    val unit: String = "",
    val kind: String = "stated",
    val source: String = "",
    val date_verified: String = "",
    val review_days: Int = 90,
    val superseded: Boolean = false,
    val superseded_by: String? = null,
)

@Serializable
data class SeedFile(val version: Int = 1, val note: String = "", val facts: List<SeedFact> = emptyList())

object SeedFacts {

    private val json = Json { ignoreUnknownKeys = true }

    fun parse(text: String): List<SeedFact> = json.decodeFromString<SeedFile>(text).facts

    /** Subject/key pairs so the extractor recognises a seeded subject before the store is seeded. */
    fun subjects(): List<Pair<String, String>> =
        DEFAULTS.map { it.subject to it.id }

    fun units(): Map<String, String> = DEFAULTS.filter { it.unit.isNotEmpty() }.associate { it.id to it.unit }

    /**
     * A compiled copy of assets/knowledge/facts.json, so extraction works on the very first message
     * before the import has run. Values here are never served: fact() reads the store.
     */
    val DEFAULTS: List<SeedFact> =
        listOf(
            SeedFact("work.target_net_per_shift", "صافي هدف الشيفت", "1000", "EGP", "stated", "", "2026-12-14", 180),
            SeedFact("work.car_rent_per_shift", "إيجار العربية في الشيفت", "500", "EGP", "stated", "", "2026-12-14", 180),
            SeedFact("work.fuel_per_shift", "البنزين في الشيفت", "300", "EGP", "stated", "", "2026-12-26", 60),
            SeedFact("work.fuel_per_shift.old", "البنزين في الشيفت (قيمة قديمة)", "250", "EGP", "stated", "", "2026-12-14", 60, true, "work.fuel_per_shift"),
            SeedFact("work.fuel_per_km", "سعر البنزين لكل كيلومتر", "1.5", "EGP/km", "stated", "", "2026-12-26", 30),
            SeedFact("work.min_price_per_km", "أقل سعر مقبول للكيلومتر", "10", "EGP/km", "stated", "", "2026-12-30", 60),
            SeedFact(
                "work.price_floor_basis",
                "الأرضية على الصافي ولا على الإجمالي؟",
                "صافي بعد عمولة ديدي",
                "",
                "stated",
                "كلامه، 30 ديسمبر 2026: «١٠ صافي ايدي او عمولة ديدي»",
                "2026-12-30",
                180,
            ),
            SeedFact("work.shift_hours", "طول الشيفت", "8", "hour", "stated", "", "2026-12-14", 180),
            SeedFact("work.shift_km_allowance", "مسافة الشيفت المسموحة", "200", "km", "stated", "", "2026-12-14", 180),
            SeedFact("work.platforms", "المنصات اللي بيشتغل عليها", "Uber و DiDi", "", "stated", "", "2026-12-14", 365),
            SeedFact("work.morning_peak", "الصبح وقت الذروة", "مشاوير أكتر وأسعار أعلى", "", "stated", "", "2026-12-14", 365),
            SeedFact(
                "work.uber_bonus",
                "بونص Uber",
                "100 لكل 10 مشاوير",
                "EGP",
                "stated",
                "صحّحه، 30 ديسمبر 2026: «ده بونص ممكن يتحقق وممكن ميتحققش» — مش عمولة بتتخصم، سعر المشوار كله ليه",
                "2026-12-30",
                30,
            ),
            SeedFact("work.uber_price_note", "سعر المشوار في Uber", "بيظهر قبل خصم العمولة", "", "stated", "", "2026-12-14", 90),
            SeedFact("work.didi_commission", "عمولة DiDi", "8", "%", "stated", "أكدها تاني، 30 ديسمبر 2026", "2026-12-30", 30),
            SeedFact(
                "work.didi_bonus",
                "بونص ديدي على كل رحلة",
                "بين 8 و 16",
                "EGP",
                "stated",
                "كلامه، 30 ديسمبر 2026: «في بونص علي كل رحلة من ٨ جنيى الي ١٦ جنية» — دخل يتحسب معاه، مش رسم عليه",
                "2026-12-30",
                30,
            ),
            SeedFact("work.gross_per_shift", "الإجمالي المطلوب في الشيفت", "1800", "EGP", "derived", "", "2026-12-26", 30),
            SeedFact("work.per_hour", "المطلوب في الساعة", "225", "EGP/hour", "derived", "", "2026-12-26", 30),
            SeedFact("work.per_km", "المطلوب لكل كيلومتر", "9", "EGP/km", "derived", "", "2026-12-26", 30),
            SeedFact("work.fuel_includes_cng", "سعر الكيلومتر شامل الغاز؟", "مش متأكد", "", "assumption", "", "2026-12-26", 7),
            SeedFact(
                "work.uber_bonus_scope",
                "بونص Uber لكل حساب ولا لكل عربية؟",
                "مش معروف",
                "",
                "assumption",
                "سؤال مفتوح من 14 ديسمبر، لسه من غير جواب",
                "2026-12-30",
                7,
            ),
            SeedFact(
                "work.didi_bonus_windows",
                "البونص بيفرق مع الوقت؟",
                "مش متأكد — مفيش كلام منه على التوقيت",
                "",
                "assumption",
                "افتراض مني، هو مقالوش",
                "2026-12-30",
                7,
            ),
            SeedFact("work.deadhead_rule", "قاعدة المشي الفاضي", "أقل من 25", "%", "assumption", "", "2026-12-14", 7),
        )
}
