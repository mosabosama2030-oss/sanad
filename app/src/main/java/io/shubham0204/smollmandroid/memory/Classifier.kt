package io.shubham0204.smollmandroid.memory

/**
 * Which of the eight topics a segment belongs to, plus the free tags (place, person, project, day).
 *
 * Classification only decides where a note is filed. It never hides a note from retrieval: a note
 * filed under general is still a note.
 */
object Classifier {

    private val TOPIC_WORDS: Map<String, Map<String, Double>> =
        mapOf(
            TOPIC_WORK to mapOf(
                "شغل" to 2.0, "شيفت" to 3.0, "مشوار" to 2.0, "مشاوير" to 2.0, "اوبر" to 3.0, "ديدي" to 3.0,
                "عربيه" to 2.0, "عموله" to 3.0, "ايجار" to 2.0, "رحله" to 1.5, "زبون" to 2.0, "تاكسي" to 2.0,
                "بنزين" to 1.0, "كيلومتر" to 2.0, "دليفري" to 2.0, "ورديه" to 2.0, "كابتن" to 2.0,
            ),
            TOPIC_MONEY to mapOf(
                "فلوس" to 3.0, "جنيه" to 2.0, "سعر" to 2.0, "تكلفه" to 2.0, "مصاريف" to 3.0, "دفع" to 2.0,
                "دفعت" to 2.0, "راتب" to 3.0, "قسط" to 3.0, "مبلغ" to 2.0, "حساب" to 1.5, "ميزانيه" to 3.0,
                "دين" to 2.0, "سلفه" to 2.0, "وفرت" to 2.0, "صرفت" to 2.0,
            ),
            TOPIC_TIME to mapOf(
                "النهارده" to 2.0, "امبارح" to 2.0, "بكره" to 2.0, "الساعه" to 2.0, "الصبح" to 2.0,
                "بالليل" to 2.0, "اسبوع" to 2.0, "شهر" to 1.5, "موعد" to 2.0, "معاد" to 2.0, "اجازه" to 2.0,
                "دقيقه" to 1.0, "ساعه" to 1.0, "يوم" to 1.0,
            ),
            TOPIC_HOME to mapOf(
                "بيت" to 3.0, "شقه" to 3.0, "اوضه" to 2.0, "مطبخ" to 3.0, "كهربا" to 2.0, "ميه" to 1.5,
                "غاز" to 2.0, "غسيل" to 2.0, "اثاث" to 3.0, "نجار" to 2.0, "سباك" to 3.0, "لمبه" to 2.0,
                "تكييف" to 2.0, "ايجار الشقه" to 3.0,
            ),
            TOPIC_FAMILY to mapOf(
                "مراتي" to 3.0, "جوزي" to 3.0, "بنتي" to 3.0, "ابني" to 3.0, "ولادي" to 3.0, "اولادي" to 3.0,
                "امي" to 3.0, "ابويا" to 3.0, "اخويا" to 3.0, "اختي" to 3.0, "العيله" to 3.0, "بابا" to 2.0,
                "ماما" to 2.0, "حماتي" to 3.0, "عمي" to 2.0, "خالتي" to 2.0, "نسايبي" to 3.0, "ابني" to 3.0,
            ),
            TOPIC_HEALTH to mapOf(
                "صحه" to 3.0, "دكتور" to 3.0, "دوا" to 3.0, "دواء" to 3.0, "وجع" to 3.0, "تعبان" to 3.0,
                "نوم" to 1.5, "ضغط" to 2.0, "سكر" to 2.0, "مستشفي" to 3.0, "عياده" to 3.0, "تحاليل" to 3.0,
                "صداع" to 3.0, "سخونيه" to 3.0, "كحه" to 2.0,
            ),
            TOPIC_PROJECTS to mapOf(
                "مشروع" to 3.0, "فكره" to 1.5, "تطبيق" to 3.0, "برنامج" to 2.0, "خطه" to 2.0, "كود" to 2.5,
                "ريبو" to 3.0, "برانش" to 3.0, "ابك" to 2.0, "سند" to 2.0, "فليت" to 2.0, "سيرفر" to 2.0,
                "بيانات" to 1.5, "موديل" to 2.0, "تصميم" to 1.5,
            ),
            TOPIC_EDUCATION to mapOf(
                "مذاكره" to 3.0, "درس" to 3.0, "امتحان" to 3.0, "مدرسه" to 3.0, "كتاب" to 2.5, "كورس" to 3.0,
                "جامعه" to 3.0, "مدرس" to 2.5, "شرح" to 2.0, "واجب" to 3.0, "تيرم" to 3.0,
            ),
        )

    /** Places he actually moves between. A tag, never a topic. */
    val PLACES =
        listOf(
            "المعادي", "المهندسين", "مدينه نصر", "مصر الجديده", "حلوان", "شبرا", "الزمالك", "وسط البلد",
            "التحرير", "الجيزه", "الهرم", "فيصل", "الدقي", "العجوزه", "المطريه", "عين شمس", "العبور",
            "الشيخ زايد", "اكتوبر", "التجمع", "الرحاب", "مدينتي", "حدايق القبه", "السيده زينب", "المعصره",
            "طره", "المقطم", "النزهه", "مصر القديمه", "بولاق", "امبابه", "الوراق", "اوسيم", "كرداسه",
            "المرج", "الزيتون", "الشرابيه", "الساحل", "روض الفرج", "الوايلي", "شبرا الخيمه", "القاهره",
            "الجونه", "الساحل الشمالي", "الاسكندريه", "العين السخنه", "بدر", "الشروق", "القليوبيه",
        )

    val FAMILY_WORDS =
        listOf(
            "مراتي", "جوزي", "بنتي", "ابني", "ولادي", "اولادي", "امي", "ابويا", "اخويا", "اختي", "العيله",
            "حماتي", "عمي", "خالتي", "نسايبي", "بابا", "ماما", "ابنتي", "ابني",
        )

    val PROJECT_WORDS = listOf("سند", "فليت كوماندر", "fleet commander", "الموصلات", "الذاكره", "العقول")

    fun topicScores(raw: String): List<Pair<String, Double>> {
        val words = Text.contentWords(raw).toSet()
        val out = ArrayList<Pair<String, Double>>(8)
        for ((topic, table) in TOPIC_WORDS) {
            var score = 0.0
            for ((w, weight) in table) {
                val stem = Text.stem(Text.normalise(w))
                if (stem in words) score += weight
            }
            if (score > 0) out.add(topic to score)
        }
        out.sortWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first })
        return out
    }

    fun topic(raw: String): String {
        val s = topicScores(raw)
        if (s.isEmpty()) return TOPIC_GENERAL
        val best = s[0]
        val second = s.getOrNull(1)
        // Two topics almost equal is not a classification, it is a guess: file it as general.
        if (second != null && best.second - second.second < 1.0) return TOPIC_GENERAL
        if (best.second < 2.0) return TOPIC_GENERAL
        return best.first
    }

    fun tags(raw: String, today: java.time.LocalDate): List<String> {
        val n = " " + Text.normalise(raw) + " "
        val out = LinkedHashSet<String>()
        for (p in PLACES) {
            val pn = Text.normalise(p)
            if (n.contains(" $pn ") || n.contains(" $pn،") || n.contains("$pn ")) out.add("place:" + Text.slug(p))
        }
        for (p in FAMILY_WORDS) if (n.contains(" " + Text.normalise(p) + " ")) out.add("person:" + Text.slug(p))
        for (p in PROJECT_WORDS) {
            val pn = Text.normalise(p)
            if (n.contains(" $pn ") || n.contains("$pn ") || n.contains(" $pn،")) out.add("project:" + Text.slug(p))
        }
        Days.dayIn(raw, today)?.let { out.add("day:$it") }
        return out.toList()
    }
}
