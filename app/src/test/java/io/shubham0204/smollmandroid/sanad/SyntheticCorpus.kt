package io.shubham0204.smollmandroid.sanad

import io.shubham0204.smollmandroid.engine.CorpusFile
import io.shubham0204.smollmandroid.engine.FormDef
import io.shubham0204.smollmandroid.engine.IntentDef
import io.shubham0204.smollmandroid.engine.SlotDef
import java.io.File
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * A corpus at the size the product is meant to reach, generated deterministically.
 *
 * The point is not realistic Arabic prose; it is the right shape at the right size. Every intent has
 * several surface forms that share tokens with the rest of its topic, which is what makes the index
 * expensive: dense postings, repeated stems, thousands of distinct normalised forms. A generator that
 * gave every intent unique words would measure a corpus that costs nothing.
 *
 * The files are written through the same @Serializable classes the app parses, so a schema drift
 * breaks this generator instead of silently measuring something the loader cannot read.
 */
object SyntheticCorpus {

    data class Spec(
        val domains: Int = 10,
        val topicsPerDomain: Int = 5,
        val intentsPerTopic: Int = 200,
    ) {
        val intents: Int get() = domains * topicsPerDomain * intentsPerTopic
    }

    private val domainNames =
        listOf("work", "time", "home", "money", "health", "family", "ideas", "learn", "general", "smalltalk")

    private val verbs =
        listOf("عايز", "محتاج", "فاكر", "نسيت", "قولي", "وريني", "احسب", "سجل", "احجز", "راجع")
    private val subjects =
        listOf("الشيفت", "الحساب", "المشوار", "الفاتورة", "الإيجار", "العربية", "البنزين", "المكافأة", "المصاريف", "الموعد")
    private val qualifiers =
        listOf("النهاردة", "بكرة", "الشهر ده", "الأسبوع اللي فات", "الصبح", "بالليل", "بالظبط", "تقريباً", "كله", "لوحده")
    private val tails =
        listOf("", "يا سند", "من فضلك", "على فكرة", "بسرعة", "بالراحة")

    private val json = Json { encodeDefaults = true }

    /** Writes one directory per domain and one file per topic, the layout CorpusLoader.load reads. */
    fun write(root: File, spec: Spec = Spec()): Spec {
        require(domainNames.size >= spec.domains) { "only ${domainNames.size} domain names defined" }
        root.mkdirs()
        for (d in 0 until spec.domains) {
            val domain = domainNames[d]
            val domainDir = File(root, domain).apply { mkdirs() }
            for (t in 0 until spec.topicsPerDomain) {
                val topic = "topic_${t + 1}"
                val intents = ArrayList<IntentDef>(spec.intentsPerTopic)
                for (i in 0 until spec.intentsPerTopic) {
                    intents.add(intent(domain, topic, i))
                }
                File(domainDir, "$topic.json").writeText(json.encodeToString(CorpusFile(domain, 1, intents)))
            }
        }
        return spec
    }

    private fun intent(domain: String, topic: String, i: Int): IntentDef {
        val verb = verbs[i % verbs.size]
        val subject = subjects[(i / 3) % subjects.size]
        val qualifier = qualifiers[(i / 7) % qualifiers.size]
        val tail = tails[(i / 11) % tails.size]
        val forms = ArrayList<FormDef>(5)
        forms.add(FormDef("$verb $subject $qualifier $tail".trim(), "eg"))
        forms.add(FormDef("$subject $qualifier $verb".trim(), "eg"))
        forms.add(FormDef("$verb $subject", "eg"))
        forms.add(FormDef("$subject $qualifier", "eg"))
        if (i % 4 == 0) forms.add(FormDef("$verb $subject $qualifier رقم $i", "msa"))
        return IntentDef(
            id = "${domain}_${topic}_$i",
            brain = domain,
            category = topic,
            forms = forms,
            keywords = mapOf(subject to 2.0, verb to 1.5, qualifier to 1.0),
            slots = if (i % 5 == 0) listOf(SlotDef("value", "number", "قولي الرقم كام؟")) else emptyList(),
            replies = listOf("تمام، $subject اتسجل.", "خليني أتأكد من $subject الأول."),
            followups = listOf("تحب أكمّل؟"),
            priority = i % 3,
        )
    }
}
