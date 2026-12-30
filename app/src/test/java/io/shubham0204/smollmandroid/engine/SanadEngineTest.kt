package io.shubham0204.smollmandroid.engine

import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The corpus is the product, so it is tested like one: schema, duplicate forms, a real question
 * set, and an adversarial set that must never be answered.
 *
 * The questions in testset.json were written as real phrasings, not as copies of the corpus forms,
 * and are extended before an intent is added rather than after.
 */
class SanadEngineTest {

    private val root = File("src/main/assets/corpus")
    private val domains = CorpusLoader.loadFromDir(root)
    private val engine = SanadEngine(domains)

    @Serializable private data class Case(val q: String, val intent: String? = null)
    @Serializable private data class CaseFile(val cases: List<Case>)

    private val json = Json { ignoreUnknownKeys = true }

    private fun cases(name: String): List<Case> =
        json.decodeFromString<CaseFile>(File("src/test/resources/$name").readText()).cases

    /**
     * The question-only sets carry a bare list of strings, while the labelled set carries objects.
     * Both are read here so a schema difference can never again look like a failure of the thing
     * under test: an exception in the loader must not be mistaken for an invented answer.
     */
    private fun questions(name: String): List<String> {
        val root = Json.parseToJsonElement(File("src/test/resources/$name").readText()).jsonObject
        val array = root["cases"] as JsonArray
        return array.mapNotNull { el ->
            when {
                el is JsonPrimitive -> el.contentOrNull
                else -> el.jsonObject["q"]?.jsonPrimitive?.contentOrNull
            }
        }
    }

    @Test
    fun corpusLoadsAsATree() {
        assertEquals(listOf("general", "smalltalk", "time", "work"), domains.map { it.name })
        assertTrue("corpus should hold intents", engine.intentCount >= 40)
        // the tree is reported as numbers so growth is visible, not claimed
        println("tree domains=${domains.size} topics=${engine.topicCount} intents=${engine.intentCount} forms=${engine.formCount}")
        for ((domain, topics) in engine.tree()) println("  $domain: ${topics.entries.joinToString { "${it.key}=${it.value}" }}")
    }

    @Test
    fun thinTopicsDoNotAnswerAlone() {
        for (d in domains) {
            for (t in d.topics) {
                if (t.intents.size < MIN_TOPIC_INTENTS) {
                    assertTrue("${d.name}/${t.name} must not answer alone", !t.canAnswerAlone)
                }
            }
        }
    }

    @Test
    fun everyIntentIsWellFormed() {
        for (b in domains) {
            for (it in b.intents) {
                assertTrue("${it.id} needs an id", it.id.isNotBlank())
                assertTrue("${it.id} needs at least two surface forms", it.forms.size >= 2)
                assertTrue("${it.id} needs a reply", it.def.replies.isNotEmpty())
                assertTrue("${it.id} needs a category", it.category.isNotBlank())
            }
        }
    }

    @Test
    fun noTwoIntentsShareASurfaceForm() {
        val clashes = CorpusLoader.duplicateForms(domains)
        assertTrue("duplicate forms: $clashes", clashes.isEmpty())
    }

    @Test
    fun answersTheRealQuestionSet() {
        val perBrain = HashMap<String, IntArray>()
        val brainOf = HashMap<String, String>()
        for (b in domains) for (it in b.intents) brainOf[it.id] = b.name
        var right = 0
        var wrong = 0
        var missed = 0
        val failures = ArrayList<String>()

        for (c in cases("testset.json")) {
            val ans = engine.respond(c.q, DialogueState())
            val expected = c.intent
            val key = if (expected == null) "none" else brainOf[expected] ?: "none"
            val stats = perBrain.getOrPut(key) { IntArray(3) }
            stats[0]++
            val ok =
                if (expected == null) {
                    ans.reply.kind == ReplyKind.FALLBACK
                } else {
                    // the maths brain may answer a compute question instead of its template
                    (ans.reply.intentId == expected && ans.reply.kind != ReplyKind.FALLBACK) ||
                        (ans.reply.intentId == "math_brain" && ans.reply.kind == ReplyKind.ANSWER)
                }
            when {
                ok -> {
                    right++
                    stats[1]++
                }
                ans.reply.kind == ReplyKind.FALLBACK -> {
                    missed++
                    stats[2]++
                    failures.add("MISSED  ${c.q}  expected=$expected score=${ans.reply.score}")
                }
                else -> {
                    wrong++
                    failures.add("WRONG   ${c.q}  expected=$expected got=${ans.reply.intentId} kind=${ans.reply.kind}")
                }
            }
        }
        val total = right + wrong + missed
        for ((brain, s) in perBrain.toSortedMap()) {
            println("brain=$brain total=${s[0]} right=${s[1]} missed=${s[2]}")
        }
        println("TOTAL total=$total right=$right missed=$missed wrong=$wrong")
        failures.forEach { println(it) }
        assertTrue("wrong matches: $failures", wrong == 0)
        assertTrue("accuracy too low: $right/$total", right.toDouble() / total >= 0.95)
    }

    @Test
    fun neverInventsAnAnswer() {
        val cannot =
            domains.flatMap { b -> b.intents }
                .filter { it.category == "مش عندي" || it.id.endsWith("_unknown") }
                .map { it.id }
                .toSet()
        val invented = ArrayList<String>()
        for (q in questions("adversarial.json")) {
            val ans = engine.respond(q, DialogueState())
            if (ans.reply.kind == ReplyKind.ANSWER && ans.reply.intentId !in cannot) {
                invented.add("$q -> ${ans.reply.intentId}: ${ans.reply.text}")
            }
        }
        assertTrue("invented answers: $invented", invented.isEmpty())
    }

    @Test
    fun arithmeticIsComputedNotRecalled() {
        assertTrue(engine.respond("احسب 240*0.17").reply.text.contains("40.8"))
        assertTrue(engine.respond("احسب ١٢ في ٨").reply.text.contains("96"))
    }

    @Test
    fun slotQuestionComesBeforeAnAnswer() {
        val ans = engine.respond("الشيفت بتاعي هيخلص امتى")
        assertEquals(ReplyKind.ASK_SLOT, ans.reply.kind)
        assertTrue(ans.reply.text.isNotBlank())
    }

    @Test
    fun sameInputGivesSameReply() {
        val a = engine.respond("الساعة كام").reply.text
        val b = engine.respond("الساعة كام").reply.text
        assertEquals(a, b)
    }
                                                        }
