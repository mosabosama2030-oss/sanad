package io.shubham0204.smollmandroid.engine

import android.content.Context
import kotlin.math.ln
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * The corpus: what Sanad knows, and nothing else.
 *
 * One file per category, one directory per brain. The quality of the product is the size and
 * coverage of these files, so the schema is deliberately easy to extend by hand.
 */
@Serializable
data class FormDef(val text: String, val dialect: String = "eg")

@Serializable
data class SlotDef(
    val name: String,
    val type: String = "text",
    val ask: String = "",
    val choices: List<String> = emptyList(),
)

@Serializable
data class IntentDef(
    val id: String,
    val brain: String = "",
    val category: String = "",
    val forms: List<FormDef> = emptyList(),
    val keywords: Map<String, Double> = emptyMap(),
    val not_forms: List<String> = emptyList(),
    val slots: List<SlotDef> = emptyList(),
    val replies: List<String> = emptyList(),
    val followups: List<String> = emptyList(),
    val priority: Int = 0,
    val compute: String? = null,
    /** "messages" means the answer comes from his own notes, through the engine's search seam. */
    val retrieval: String = "",
)

@Serializable
data class CorpusFile(val brain: String = "", val version: Int = 1, val intents: List<IntentDef> = emptyList())

class Intent(val def: IntentDef) {
    val id: String get() = def.id
    val category: String get() = def.category
    val forms: List<String> get() = def.forms.map { it.text }
    val normForms: List<String> = def.forms.map { ArabicText.normalise(it.text) }
    val contentForms: List<Set<String>> = normForms.map { ArabicText.contentTokens(it) }
}

/** A topic brain: one corpus file, its own thresholds. */
class TopicBrain(val name: String, val intents: List<Intent>, val answerMin: Double = ANSWER_MIN) {
    val corpus: Corpus = Corpus(intents)
    /** A thin topic would only make the router confident and the answer empty. */
    val canAnswerAlone: Boolean get() = intents.size >= MIN_TOPIC_INTENTS
}

/**
 * A domain is a tree of topic brains. Routing is two-stage: domain first over the merged index,
 * then the topic inside it, so the cost stays flat as the number of topics grows.
 */
class Domain(val name: String, val topics: List<TopicBrain>) {
    val corpus: Corpus = Corpus(topics.flatMap { it.intents })
    val intents: List<Intent> get() = topics.flatMap { it.intents }
    val answerMin: Double = ANSWER_MIN
    val label: String
        get() =
            when (name) {
                "work" -> "الشغل والحسابات"
                "time" -> "الوقت والتواريخ"
                "general" -> "الأسئلة العامة"
                "smalltalk" -> "الكلام العادي"
                else -> name
            }
}

/** Below this, a topic brain may not answer on its own; its domain answers instead. */
const val MIN_TOPIC_INTENTS = 6

// The band between 0.60 and 0.75 held ten correct matches and no competitor: the highest score any
// wrong intent reached on a question that should not be answered was 0.55. The gate sits above that
// ceiling, not above the correct answers.
const val ANSWER_MIN = 0.60
const val CLARIFY_MIN = 0.55
const val MARGIN = 0.08
const val BRAIN_MARGIN = 0.05

class Corpus(val intents: List<Intent>) {
    val byId: Map<String, Intent> = intents.associateBy { it.id }

    private val exact = HashMap<String, MutableList<String>>()
    private val filler = HashMap<String, MutableList<String>>()
    private val postings = HashMap<String, MutableSet<String>>()
    private val idf = HashMap<String, Double>()

    init {
        val df = HashMap<String, MutableSet<String>>()
        for (it in intents) {
            for (form in it.normForms) {
                exact.getOrPut(form) { mutableListOf() }.add(it.id)
                filler.getOrPut(ArabicText.stripFillers(form)) { mutableListOf() }.add(it.id)
                for (t in ArabicText.tokens(form).map { ArabicText.stem(it) }.toSet()) {
                    df.getOrPut(t) { mutableSetOf() }.add(it.id)
                    postings.getOrPut(t) { mutableSetOf() }.add(it.id)
                }
            }
        }
        val n = maxOf(1, intents.size)
        for ((t, ids) in df) idf[t] = ln(1.0 + n.toDouble() / (1 + ids.size))
    }

    fun exactMatches(norm: String): List<String> = exact[norm] ?: emptyList()

    fun fillerMatches(stripped: String): List<String> = filler[stripped] ?: emptyList()

    fun idf(token: String): Double = idf[token] ?: ln(1.0 + intents.size)

    fun candidates(norm: String): Set<String> {
        val out = HashSet<String>()
        for (t in ArabicText.tokens(norm).map { ArabicText.stem(it) }.toSet()) {
            postings[t]?.let { out.addAll(it) }
        }
        return out
    }
}

/**
 * Where a brain's data comes from. Two calls only, so a prebuilt index can be swapped in
 * without touching the engine.
 */
interface CorpusSource {
    fun domains(): List<Domain>
    fun intentsFor(topic: String): List<Intent>
}

object CorpusLoader {
    private val json = Json { ignoreUnknownKeys = true }

    private fun topicsOf(dir: java.io.File): List<TopicBrain> {
        val topics = ArrayList<TopicBrain>()
        val files = dir.listFiles { f -> f.name.endsWith(".json") }?.sortedBy { it.name } ?: return topics
        for (file in files) {
            val parsed = json.decodeFromString<CorpusFile>(file.readText())
            val intents =
                parsed.intents.map { def ->
                    Intent(def.copy(brain = if (def.brain.isEmpty()) dir.name else def.brain))
                }
            if (intents.isNotEmpty()) topics.add(TopicBrain(file.nameWithoutExtension, intents))
        }
        return topics
    }

    /** Same loader for unit tests, which run without an Android Context. */
    fun loadFromDir(root: java.io.File): List<Domain> {
        val domains = ArrayList<Domain>()
        val dirs = root.listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: return domains
        for (dir in dirs) {
            val topics = topicsOf(dir)
            if (topics.isNotEmpty()) domains.add(Domain(dir.name, topics))
        }
        return domains
    }

    /** Two intents sharing a surface form will fight, and the wrong one can win silently. */
    fun duplicateForms(domains: List<Domain>): List<String> {
        val seen = HashMap<String, String>()
        val clashes = ArrayList<String>()
        for (b in domains) {
            for (it in b.intents) {
                for (form in it.normForms) {
                    val owner = seen.putIfAbsent(form, it.id)
                    if (owner != null && owner != it.id) clashes.add("$form: $owner / ${it.id}")
                }
            }
        }
        return clashes
    }

    fun load(context: Context): List<Domain> {
        val domains = ArrayList<Domain>()
        val domainNames: List<String> = context.assets.list("corpus")?.sorted() ?: emptyList()
        for (domainName in domainNames) {
            val files: List<String> = context.assets.list("corpus/$domainName")?.sorted() ?: continue
            val topics = ArrayList<TopicBrain>()
            for (file in files) {
                if (!file.endsWith(".json")) continue
                val text =
                    context.assets.open("corpus/$domainName/$file").bufferedReader().use { it.readText() }
                val parsed = json.decodeFromString<CorpusFile>(text)
                val intents =
                    parsed.intents.map { def ->
                        Intent(def.copy(brain = if (def.brain.isEmpty()) domainName else def.brain))
                    }
                if (intents.isNotEmpty()) {
                    topics.add(TopicBrain(file.removeSuffix(".json"), intents))
                }
            }
            if (topics.isNotEmpty()) domains.add(Domain(domainName, topics))
        }
        return domains
    }
}

/**
 * The reader for the numbers the compute kinds use.
 *
 * It reads records, not sentences, and it reads them from wherever the app points it: the packaged
 * seed asset here, and the live store once the memory package owns it. The engine never learns
 * where they came from, which is the whole point of the seam.
 *
 * Two rules the file itself carries: a superseded record is never current, so it is dropped, and a
 * record whose value is not a number is never silently turned into one.
 */
@Serializable
data class FactRecord(
    val id: String = "",
    val subject: String = "",
    val value: JsonElement? = null,
    val unit: String = "",
    val kind: String = "",
    val source: String = "",
    val date_verified: String = "",
    val review_days: Int = 0,
    val superseded: Boolean = false,
)

@Serializable
data class FactFile(val version: Int = 1, val note: String = "", val facts: List<FactRecord> = emptyList())

object FactsLoader {

    private val json = Json { ignoreUnknownKeys = true }

    fun load(context: Context): Map<String, Double> =
        runCatching { context.assets.open("knowledge/facts.json").bufferedReader().use { it.readText() } }
            .getOrNull()
            ?.let { parse(it) }
            ?: emptyMap()

    fun loadFromDir(file: java.io.File): Map<String, Double> =
        runCatching { file.readText() }.getOrNull()?.let { parse(it) } ?: emptyMap()

    fun parse(text: String): Map<String, Double> {
        val parsed = runCatching { json.decodeFromString<FactFile>(text) }.getOrNull() ?: return emptyMap()
        val out = LinkedHashMap<String, Double>()
        for (f in parsed.facts) {
            if (f.superseded) continue
            if (f.id.isBlank()) continue
            val primitive = f.value as? JsonPrimitive ?: continue
            val number = primitive.content.toDoubleOrNull() ?: continue
            out[f.id] = number
        }
        return out
    }
}
