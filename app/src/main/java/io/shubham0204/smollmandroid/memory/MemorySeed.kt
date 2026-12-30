package io.shubham0204.smollmandroid.memory

/**
 * Importing the seed once.
 *
 * The seed is provenance: it says where the first facts came from. It is not a second source of
 * truth, so this runs once, and after that every read goes to the store.
 *
 * Two rules the audit set, both applied here:
 * - a value that is not a single number keeps valueNum = NULL, so the maths brain refuses it
 *   instead of computing on the first number it can find inside a sentence;
 * - the old fuel figure is not a second subject. It is an older version of the same key, so a
 *   search for البنزين finds one subject with two versions and never two live values.
 */
object MemorySeed {

    data class Report(val imported: Int, val versions: Int, val folded: Int, val skipped: Int)

    fun import(store: MemoryStore, seeds: List<SeedFact> = SeedFacts.DEFAULTS): Report = store.transaction {
        importIn(store, seeds)
    }

    // tx-inherited: import() opens the transaction and calls this
    private fun importIn(store: MemoryStore, seeds: List<SeedFact>): Report {
        var imported = 0
        var versions = 0
        var folded = 0
        var skipped = 0
        for (s in seeds) {
            if (store.fact(s.id)?.liveVersionId != null) {
                skipped++
                continue
            }
            val (num, type) = classify(s.value)
            val key = if (s.superseded_by != null) s.superseded_by else s.id
            val base = store.fact(key)
            if (s.superseded && s.superseded_by != null) {
                // An older value of a subject that is already here: a version, not a fact.
                // The guard above tests the .old id, which never exists as a fact, so it cannot
                // catch a second import. Without this check every launch adds another copy of the
                // same old value: measured 24 versions after one import, 26 after two.
                if (store.versions(key).any { it.valueText == s.value && it.dateFrom == s.date_verified }) {
                    skipped++
                    continue
                }
                val liveDate = base?.dateVerified?.takeIf { it.isNotEmpty() } ?: s.date_verified
                store.insertVersion(
                    FactVersion(
                        factKey = key,
                        valueText = s.value,
                        valueNum = num,
                        valueType = type,
                        unit = s.unit,
                        dateFrom = s.date_verified,
                        dateTo = liveDate,
                        sourceSegmentId = 0,
                        note = "القيمة القديمة، اتغيرت في $liveDate",
                    ),
                )
                versions++
                folded++
                continue
            }
            val fact =
                base?.copy(subject = if (base.subject.isEmpty()) s.subject else base.subject)
                    ?: Fact(
                        key = key,
                        subject = s.subject,
                        kind = s.kind,
                        topic = topicOf(key),
                        dateVerified = s.date_verified,
                        reviewDays = s.review_days,
                    )
            val factId = if (base == null) store.insertFact(fact) else base.id
            val existingLive = store.liveVersion(key)
            if (existingLive == null) {
                val vid =
                    store.insertVersion(
                        FactVersion(
                            factKey = key,
                            valueText = s.value,
                            valueNum = num,
                            valueType = type,
                            unit = s.unit,
                            dateFrom = s.date_verified,
                            dateTo = null,
                            sourceSegmentId = 0,
                            note = if (s.source.isEmpty()) "من الملف الأولي" else s.source,
                        ),
                    )
                store.updateFact(fact.copy(id = factId, liveVersionId = vid))
                imported++
                versions++
            } else {
                skipped++
            }
        }
        if (store.bonuses().isEmpty()) {
            for (b in Promos.defaults()) store.insertBonus(b)
        }
        return Report(imported, versions, folded, skipped)
    }

    /**
     * A single number and nothing else becomes numeric. "بين 8 و 16" is a range, "8% من المشوار" is a
     * percentage inside prose, "100 جنيه لكل 10 مشاوير" holds two numbers: all of them stay text,
     * with valueNum = NULL, and no calculation will be made from them.
     */
    fun classify(value: String): Pair<Double?, String> {
        val v = value.trim()
        // A bare number, decimal included, is the only thing that becomes arithmetic.
        Text.parseNumber(v)?.let { return it to "number" }
        val words = Text.words(v)
        val numbers = words.mapNotNull { Text.parseNumber(it) ?: Text.numberWord(it) }
        val bounded = listOf("بين", "لـ", "الي", "أقل", "اقل", "أكتر", "اكتر", "اكثر", "من", "حتي", "حتى", "~")
            .any { v.contains(it) } || v.contains("-")
        return when {
            numbers.size == 2 && bounded -> null to "range"
            numbers.isNotEmpty() && v.contains("%") -> null to "percent"
            numbers.isNotEmpty() && bounded -> null to "range"
            numbers.isNotEmpty() -> null to "text"
            else -> null to "text"
        }
    }

    /**
     * The one rule the maths must not get wrong: the floor is compared with net, not with the price
     * on the offer. A gross comparison makes every offer look better than it is.
     */
    fun floorRule(): String =
        "قارن الصافي بالأرضية: سعر العرض ناقص عمولة ديدي (٨٪) زائد البونص (٨–١٦ جنيه)، بعدين اقسم على المسافة، " +
            "وبعدين قارن بـ ١٠ جنيه للكيلو. المقارنة بالإجمالي بتخلي كل مشوار يبان أحسن من حقيقته."

    fun topicOf(key: String): String =
        when {
            key.startsWith("work.") -> TOPIC_WORK
            key.startsWith("money.") -> TOPIC_MONEY
            key.startsWith("time.") -> TOPIC_TIME
            key.startsWith("home.") -> TOPIC_HOME
            key.startsWith("family.") -> TOPIC_FAMILY
            key.startsWith("health.") -> TOPIC_HEALTH
            key.startsWith("projects.") -> TOPIC_PROJECTS
            key.startsWith("education.") -> TOPIC_EDUCATION
            else -> TOPIC_GENERAL
        }
}
